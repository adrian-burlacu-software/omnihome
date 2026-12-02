import React from 'react';
import { Info } from 'lucide-react';

interface NoticeNoteProps {
  text: string;
}

export const NoticeNote: React.FC<NoticeNoteProps> = ({ text }) => {
  if (!text.trim()) return null;
  return (
    <div className="notice-note" role="note">
      <Info size={14} className="notice-note__icon" aria-hidden="true" />
      <span>{text}</span>
    </div>
  );
};
